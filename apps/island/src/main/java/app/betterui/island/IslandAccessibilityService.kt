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
    private var system: SystemEvents? = null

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
                aodOverlay?.arm()
                return
            }
            // The phone is in use: the AOD picture must be gone, whatever the display reports.
            aodOverlay?.hide(fade = true)
            if (i.action == Intent.ACTION_USER_PRESENT) UnlockEffect.play(this@IslandAccessibilityService)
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
        aodOverlay?.refresh()
        island?.applyConfig(prefs)
        live?.refresh()
        updateGeometry()
        updateIsland()
        updateTrigger()
        updateTouchWindow()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Android can connect a service again without destroying it (the user toggles it, or the
        // system rebinds after a crash elsewhere): drop the previous windows, receivers and
        // listeners first, or they'd be added twice and leak.
        if (connected) teardown()
        connected = true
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
        system = SystemEvents(this) { e ->
            island?.pill?.flash(e)
            island?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }.also { it.start() }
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
        aodOverlay = AodOverlay(this).also { it.start() }
        flashlight = FlashlightIsland(this).also {
            it.onTorchChanged = { updateIsland() }
            it.start()
        }
        Hub.onPosted(recPosted)
        Hub.onRemoved(recRemoved)
    }

    /** The screen recorder's ongoing notification, while a recording runs. */
    private var recording: android.service.notification.StatusBarNotification? = null

    /**
     * Best guess at "this is a screen recording": an ongoing notification from a screen recorder
     * (Samsung's, AOSP's or one that says so). There is no public rootless API for other apps'
     * recordings, so this reads the notification.
     */
    private fun isScreenRecording(sbn: android.service.notification.StatusBarNotification): Boolean {
        if (!sbn.isOngoing) return false
        val pkg = sbn.packageName.lowercase()
        if ("screenrecord" in pkg || pkg == "com.samsung.android.app.smartcapture") return true
        val n = sbn.notification
        val ch = (n.channelId ?: "").lowercase()
        if ("screen_record" in ch || "screenrecord" in ch) return true
        val text = (n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() ?: "").lowercase() + " " +
            (n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString() ?: "").lowercase()
        return "screen record" in text
    }

    private val recPosted: (android.service.notification.StatusBarNotification) -> Unit = { sbn ->
        if (isScreenRecording(sbn)) {
            recording = sbn
            updateIsland()
        }
    }
    private val recRemoved: (android.service.notification.StatusBarNotification) -> Unit = { sbn ->
        if (recording?.key == sbn.key) {
            recording = null
            updateIsland()
        }
    }

    private var flashlight: FlashlightIsland? = null

    /** The camera punch's centre and radius on screen, for things that grow out of it. */
    private val islandLoc = IntArray(2)

    /** Where the island (pill and side punches) is on screen; false when it isn't shown. */
    fun islandRectOnScreen(out: android.graphics.RectF): Boolean {
        val v = island ?: return false
        if (!v.isAttachedToWindow) return false
        v.pill.bounds(out)
        val half = v.visualR * 4f + 18 * dp
        val around = android.graphics.RectF(v.punchX - half, v.punchY - v.visualR * 1.8f, v.punchX + half, v.punchY + v.visualR * 1.8f)
        if (out.width() <= 0f || out.height() <= 0f) out.set(around) else out.union(around)
        v.getLocationOnScreen(islandLoc)
        out.offset(islandLoc[0].toFloat(), islandLoc[1].toFloat())
        return true
    }

    fun punchInfo(): Triple<Float, Float, Float> {
        val v = island ?: return Triple(resources.displayMetrics.widthPixels / 2f, 14 * dp, 11 * dp)
        return Triple(v.punchX, v.punchY, v.visualR)
    }

    /** Full-screen AOD picture (beta). */
    var aodOverlay: AodOverlay? = null
        private set

    /** Key events are only watched while the AOD picture is on (its emergency stop). */
    fun setKeyFilter(on: Boolean) {
        val info = serviceInfo ?: return
        val flag = android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        val want = if (on) info.flags or flag else info.flags and flag.inv()
        if (want != info.flags) {
            info.flags = want
            serviceInfo = info
        }
    }

    override fun onKeyEvent(event: android.view.KeyEvent): Boolean = aodOverlay?.onKey(event) ?: false

    /** True between onServiceConnected and teardown. */
    private var connected = false

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        teardown()
        super.onDestroy()
    }

    /** Undoes onServiceConnected; safe to call more than once. */
    private fun teardown() {
        if (!connected) return
        connected = false
        aodOverlay?.stop()
        aodOverlay = null
        flashlight?.stop()
        flashlight = null
        runCatching { unregisterReceiver(screenReceiver) }
        handler.removeCallbacksAndMessages(null)
        live?.stop()
        live = null
        system?.stop()
        system = null
        Hub.remove(listenerConnected)
        Hub.removePosted(recPosted)
        Hub.removeRemoved(recRemoved)
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        if (::media.isInitialized) media.stop()
        panel?.hideNow()
        shade?.hideNow()
        listOfNotNull(island, touchView, triggerView, shadeTrigger).forEach { runCatching { wm.removeView(it) } }
        island = null
        touchView = null
        triggerView = null
        shadeTrigger = null
        panel = null
        shade = null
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
                // Sideways swipe on the island: right is the next song, left the previous one.
                if (abs(vx) > 450 * dp && abs(vx) > abs(vy) * 1.2f && media.controller != null) {
                    val forward = vx > 0
                    if (forward) media.next() else media.previous()
                    island?.nudge(forward)
                    touchView?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    return true
                }
                return false
            }
            override fun onLongPress(e: MotionEvent) = onIslandLongPress(e.rawX, e.rawY)
        })
        // A pull down on the island drags a panel down with the finger, at any speed: right of
        // the camera the control panel, left of it the shade, on the camera the swipe action
        // when that is the panel or the shade. A quick flick still runs any other swipe action.
        val pull = Pull(touch, flickOpens = false) { pullTargetAt(it) }
        touch.setOnTouchListener { _, e ->
            if (scrubTouch(e)) return@setOnTouchListener true
            // With the record out, a touch anywhere else on the screen puts it away (the touch
            // still reaches whatever is under it).
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                island?.takeIf { it.isDiscOpen }?.close()
                true
            } else {
                val wasPulling = pull.pulling
                pull.onTouch(e, start = !(island?.isDiscOpen ?: false))
                if (pull.pulling && !wasPulling) {
                    // Hand the gesture over: the detector must not also tap or fling.
                    val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    detector.onTouchEvent(cancel)
                    cancel.recycle()
                }
                if (pull.pulling || wasPulling) true else detector.onTouchEvent(e)
            }
        }
        wm.addView(touch, overlayParams(1, 1, false).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        })
        touchView = touch
    }

    private var scrubbing = false
    private var scrubLast = 0f
    private val clearScrub = Runnable { island?.scrub = -1f }

    /**
     * Sliding a finger around the record's rim scrubs the song, like a seek bar bent into a
     * circle: the ring follows the finger and the song jumps there on release (media session
     * seek, so any player that allows seeking works).
     */
    private fun scrubTouch(e: MotionEvent): Boolean {
        val view = island ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val f = view.rimFraction(e.rawX, e.rawY)
                scrubbing = f != null && media.duration() > 0L
                if (!scrubbing) return false
                handler.removeCallbacks(clearScrub)
                handler.removeCallbacks(autoClose)
                scrubLast = f!!
                view.scrub = f
                touchView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scrubbing) return false
                val raw = view.rimFraction(e.rawX, e.rawY) ?: run {
                    // Off the band: keep following the angle, so a loose finger still works.
                    val dx = e.rawX - view.punchX
                    val dy = e.rawY - view.discCenterY
                    ((((kotlin.math.atan2(dx.toDouble(), (-dy).toDouble())) / (2 * Math.PI)) + 1.0) % 1.0).toFloat()
                }
                // No wrapping past the top: it stops at the start or the end.
                val f = if (abs(raw - scrubLast) > 0.5f) (if (scrubLast > 0.5f) 1f else 0f) else raw
                if ((f * 20).toInt() != (scrubLast * 20).toInt()) touchView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                scrubLast = f
                view.scrub = f
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!scrubbing) return false
                scrubbing = false
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    media.seekTo(scrubLast)
                    touchView?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                }
                // Hold the new spot briefly while the player catches up.
                handler.postDelayed(clearScrub, if (e.actionMasked == MotionEvent.ACTION_UP) 700L else 0L)
                handler.postDelayed(autoClose, autoCloseMs())
                return true
            }
        }
        return scrubbing
    }

    private fun updateTouchWindow() {
        val view = touchView ?: return
        val isl = island ?: return
        isl.touchRect(touchRect)
        if (!Prefs.master(prefs)) touchRect.setEmpty()
        if (Prefs.master(prefs) && quickActionsOn() && isPortrait()) {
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
            triggerView, Prefs.master(prefs) && prefs.getBoolean(Prefs.PANEL_ENABLED, true) && portrait,
            rightW, statusBar, Gravity.END, panel,
        )
        // The left strip stops short of the camera, so taps on the punch still reach the island.
        val leftW = (center - islandHalf).toInt().coerceAtLeast(0)
        shadeTrigger = placeTrigger(
            shadeTrigger, Prefs.master(prefs) && prefs.getBoolean(Prefs.SHADE_ENABLED, true) && portrait && leftW > 0,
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
        val pull = Pull(v) { target }
        v.setOnTouchListener { _, e ->
            pull.onTouch(e, start = true)
            true
        }
        wm.addView(v, lp)
        triggerAdded = true
        return v
    }

    /** Which panel a pull on the island at screen x opens, or null for none. */
    private fun pullTargetAt(x: Float): ControlPanel? {
        val isl = island ?: return null
        val onCamera = abs(x - isl.punchX) <= isl.visualR + 14 * dp
        if (!onCamera) {
            return if (x > isl.punchX) panel.takeIf { prefs.getBoolean(Prefs.PANEL_ENABLED, true) }
            else shade.takeIf { prefs.getBoolean(Prefs.SHADE_ENABLED, true) }
        }
        return when (Actions.get(this, Prefs.ACTION_SWIPE_DOWN)) {
            Actions.PANEL -> panel
            Actions.NOTIFICATIONS -> shade.takeIf { prefs.getBoolean(Prefs.SHADE_ENABLED, true) }
            else -> null
        }
    }

    /**
     * Drives a panel from a pull down. It starts after a short, mostly downward travel, so a
     * slow scroll opens the panel as surely as a flick, and the panel then follows the finger.
     */
    private inner class Pull(
        private val view: View,
        /** Whether a flick too short to start the pull opens the panel (the island has its own fling). */
        private val flickOpens: Boolean = true,
        private val targetAt: (Float) -> ControlPanel?,
    ) {
        private var downX = 0f
        private var downY = 0f
        private var target: ControlPanel? = null
        private var tracker: VelocityTracker? = null
        var pulling = false
            private set
        private var armed = false

        fun onTouch(e: MotionEvent, start: Boolean) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    pulling = false
                    armed = start
                    target = null
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(e)
                    val dy = e.rawY - downY
                    val dx = e.rawX - downX
                    if (armed && !pulling && dy > 6 * dp && dy > abs(dx) * 0.8f) {
                        armed = false
                        val t = targetAt(downX) ?: return
                        target = t
                        pulling = true
                        view.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
                        // Only one of the two at a time.
                        (if (t === panel) shade else panel)?.hideNow()
                        // It springs open on the pull ("follow the finger" was removed: it misbehaved).
                        t.show()
                    }
                    if (pulling) target?.dragTo(dy)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracker?.addMovement(e)
                    tracker?.computeCurrentVelocity(1000)
                    val vy = tracker?.yVelocity ?: 0f
                    if (pulling) {
                        target?.endDrag(vy, e.actionMasked == MotionEvent.ACTION_CANCEL)
                    } else if (flickOpens && armed && e.actionMasked == MotionEvent.ACTION_UP && vy > 300 * dp && e.rawY - downY > 2 * dp) {
                        // A flick too short to have started the pull still opens it.
                        targetAt(downX)?.let { t ->
                            (if (t === panel) shade else panel)?.hideNow()
                            t.show()
                        }
                    }
                    pulling = false
                    armed = false
                    tracker?.recycle()
                    tracker = null
                }
            }
        }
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
        val master = Prefs.master(prefs)
        view.visibility = if (master) View.VISIBLE else View.GONE
        if (!master) {
            panel?.hideNow()
            shade?.hideNow()
            if (CaptureHub.running) CaptureService.stop(this)
        }
        val enabled = master && prefs.getBoolean(Prefs.ISLAND_ENABLED, true) && isPortrait()
        val show = enabled && prefs.getBoolean(Prefs.EV_MUSIC, true) && hasMusic && (media.isPlaying || recent)
        // Something running besides music: it takes the right punch.
        val action = when {
            recording != null -> IslandView.ACTION_RECORD
            flashlight?.isOn == true && prefs.getBoolean(Prefs.EV_FLASHLIGHT, true) -> IslandView.ACTION_TORCH
            else -> IslandView.ACTION_NONE
        }
        val actionShow = enabled && action != IslandView.ACTION_NONE
        val musicPlaying = show && media.isPlaying
        // Setting: all three punches always out; with nothing going on they look like cameras.
        val always = enabled && prefs.getBoolean(Prefs.ALWAYS_PUNCHES, false)
        view.setSides(
            when {
                // A running action (torch, recording) always takes the right punch, even over
                // the visualizer; it goes back to the visualizer when the action ends.
                actionShow -> IslandView.Sides.ACTION
                musicPlaying -> IslandView.Sides.MUSIC
                show -> IslandView.Sides.MUSIC
                else -> IslandView.Sides.IDLE
            },
            action,
        )
        val pillStyle = prefs.getString(Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH) == Prefs.STYLE_PILL
        if (pillStyle) {
            // Pill style: music lives in the pill, which can rest around the camera all the time.
            view.setActive(false)
            view.pill.restPill = enabled && prefs.getBoolean(Prefs.PILL_ALWAYS, true)
            view.pill.setMusicLive(show)
        } else {
            // Camera punch style: the punches carry music; an event in the pill takes over for a moment.
            view.pill.setMusicLive(false)
            view.pill.restPill = false
            view.setActive((show || actionShow || always) && !view.pill.hasEvent)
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
            if (hitPunch(x, y)) {
                // Torch on: the tap brings the flashlight card back.
                if (flashlight?.isOn == true) flashlight?.openCard() else Actions.run(this, Prefs.ACTION_TAP, media)
            }
            return
        }
        val actionSides = view.sides == IslandView.Sides.ACTION
        val idleSides = view.sides == IslandView.Sides.IDLE
        when {
            view.hitDisc(x, y) -> {
                media.playPause()
                view.pulse()
            }
            view.hitMain(x, y) -> when {
                media.controller != null -> view.toggleDisc()
                flashlight?.isOn == true -> flashlight?.openCard()
                else -> Actions.run(this, Prefs.ACTION_TAP, media)
            }
            view.hitLeft(x, y) && idleSides -> Unit
            view.hitRight(x, y) && idleSides -> Unit
            view.hitLeft(x, y) -> if (actionSides) media.playPause() else media.previous()
            view.hitRight(x, y) -> if (actionSides) openAction(view.action) else media.next()
            view.isDiscOpen -> view.close()
        }
        handler.removeCallbacks(autoClose)
        if (view.isDiscOpen) handler.postDelayed(autoClose, autoCloseMs())
    }

    /** Opens what the right punch shows: the flashlight card, or the screen recorder. */
    private fun openAction(what: Int) {
        when (what) {
            IslandView.ACTION_TORCH -> flashlight?.openCard()
            IslandView.ACTION_RECORD -> recording?.notification?.contentIntent?.let { sendAllowingStart(this, it) }
        }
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
